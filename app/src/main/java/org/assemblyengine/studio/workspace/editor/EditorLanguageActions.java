package org.assemblyengine.studio.workspace.editor;

import java.awt.Point;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import javax.swing.JMenuItem;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.text.Document;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.contracts.NewerWorld;
import org.assemblyengine.studio.contracts.SitePath;
import org.assemblyengine.studio.editor.AeEditor;
import org.assemblyengine.studio.editor.AeEditor.HoverRequest;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.jspecify.annotations.Nullable;

/// Event-thread language interactions. A reply belongs to its captured source through presentation,
/// including the time spent choosing a location or reading a destination from disk.
final class EditorLanguageActions {
  interface View {
    @Nullable Source source();

    void showCompletions(AeEditor editor, LanguageServer.Completions completions);

    @Nullable LanguageLocation chooseLocation(String title, List<LanguageLocation> locations);

    void open(Jump jump);

    void status(String message);

    void showProblem(Problem problem);
  }

  record Source(
      AeEditor editor,
      String text,
      long editRevision,
      long caretRevision,
      long navigation,
      boolean acceptsQuery,
      boolean editable) {
    boolean canComplete() {
      return editable && editor.area().isEnabled();
    }

    boolean sameBuffer(@Nullable Source other) {
      return other != null
          && editor == other.editor
          && editRevision == other.editRevision
          && caretRevision == other.caretRevision;
    }
  }

  record Jump(LanguageLocation location, Request request, Runnable unavailable) {
    boolean current() {
      return request.atOrigin();
    }

    boolean currentAfterOpen() {
      return request.atOriginWithOpenBuffer(location.file());
    }
  }

  record Problem(
      String actionId,
      String title,
      String headline,
      @Nullable String reason,
      @Nullable String details,
      @Nullable Runnable retry) {}

  enum PositionalAction {
    DEFINITION("go.definition", "textDocument/definition"),
    REFERENCES("go.references", "textDocument/references"),
    HOVER("go.hover", "textDocument/hover");

    final String id;
    final String method;

    PositionalAction(String id, String method) {
      this.id = id;
      this.method = method;
    }

    static @Nullable PositionalAction fromId(String id) {
      for (var action : values()) if (action.id.equals(id)) return action;
      return null;
    }

    Map<String, Object> arguments() {
      return this == REFERENCES ? Map.of("context", Map.of("includeDeclaration", true)) : Map.of();
    }

    String title() {
      return Actions.get(id).name().replace("…", "");
    }
  }

  private final Path root;
  private final boolean demo;
  private final LanguageServer server;
  private final View view;
  private final Timer typingPause = new Timer(250, event -> completeAfterPause());
  private @Nullable Request completion;
  private @Nullable Request command;
  private @Nullable Request pointer;
  private @Nullable Menu menu;

  EditorLanguageActions(Path root, boolean demo, LanguageServer server, View view) {
    this.root = root.toAbsolutePath().normalize();
    this.demo = demo;
    this.server = server;
    this.view = view;
    typingPause.setRepeats(false);
  }

  /// A source change invalidates replies already queued on the EDT as well as requests in flight.
  void sourceChanged() {
    var previous = completion;
    if (previous != null) {
      dismissCompletion(previous.editor());
      previous.editor().dismissCompletions();
    }
    cancelCommandAndPointer();
    if (menu != null) menu.cancel();
  }

  private void cancelCommandAndPointer() {
    if (command != null) command.cancel();
    if (pointer != null) pointer.cancel();
    command = null;
    pointer = null;
  }

  private @Nullable Source querySource() {
    var source = view.source();
    return source != null && source.acceptsQuery() ? source : null;
  }

  @Nullable Request begin() {
    var source = querySource();
    if (source == null) return null;
    sourceChanged();
    command = new Request(source, source.editor().area().getCaretPosition());
    return command;
  }

  private @Nullable Request use(@Nullable Menu clicked) {
    if (clicked == null) return begin();
    if (menu != clicked || !clicked.request.current()) return null;
    cancelCommandAndPointer();
    menu = null;
    command = clicked.request;
    command.cancelPending();
    return command;
  }

  private record Origin(
      Source source,
      Document document,
      Path file,
      int caret,
      long connection,
      Map<String, Integer> versions) {}

  /// This object is the interaction's identity. A context menu shares it across its probes and the
  /// chosen command. Retries after a failed server reply reuse the same captured position.
  final class Request {
    private final Origin origin;
    private final Map<String, Integer> position;
    private final List<CompletableFuture<Object>> pending = new ArrayList<>();
    private final boolean automatic;
    private boolean cancelled;

    private Request(Source source, int offset) {
      this(source, offset, false);
    }

    private Request(Source source, int offset, boolean automatic) {
      this.automatic = automatic;
      var editor = source.editor();
      var area = editor.area();
      var document = area.getDocument();
      origin =
          new Origin(
              source,
              document,
              editor.file(),
              area.getCaretPosition(),
              server.connectionGeneration(),
              Map.copyOf(server.fileVersions()));
      var lines = document.getDefaultRootElement();
      int line = lines.getElementIndex(offset);
      position =
          Map.of("line", line, "character", offset - lines.getElement(line).getStartOffset());
    }

    AeEditor editor() {
      return origin.source().editor();
    }

    String text() {
      return origin.source().text();
    }

    boolean current() {
      var source = querySource();
      return source != null
          && (completion != this || source.canComplete())
          && origin.source().navigation() == source.navigation()
          && at(source);
    }

    private boolean at(@Nullable Source source) {
      return matchesSource(source) && server.fileVersions().equals(origin.versions());
    }

    private boolean atOrigin() {
      return at(view.source());
    }

    /// Opening the destination registers its own overlay. Allow that one version to appear while
    /// checking that the source, connection and all other overlays still match the query.
    private boolean atOriginWithOpenBuffer(Path opened) {
      if (!matchesSource(view.source())) return false;
      var versions = new HashMap<>(server.fileVersions());
      var file = SitePath.slashed(opened);
      if (!origin.versions().containsKey(file)) versions.remove(file);
      return versions.equals(origin.versions());
    }

    private boolean matchesSource(@Nullable Source source) {
      if (cancelled || !origin.source().sameBuffer(source)) return false;
      var area = editor().area();
      return area.getDocument() == origin.document()
          && editor().file().equals(origin.file())
          && area.getCaretPosition() == origin.caret()
          && area.getText().equals(text())
          && server.connectionGeneration() == origin.connection();
    }

    private void cancel() {
      cancelled = true;
      cancelPending();
    }

    private void cancelPending() {
      pending.forEach(reply -> reply.cancel(false));
      pending.clear();
    }

    private CompletableFuture<Object> ask(
        String method, Map<String, Object> arguments, boolean positional) {
      var params = new HashMap<>(arguments);
      params.put(
          "textDocument",
          Map.of("uri", root.resolve(origin.file()).normalize().toUri().toString()));
      if (positional) params.put("position", position);
      CompletableFuture<Object> reply;
      try {
        reply = server.request(method, params, origin.connection());
      } catch (RuntimeException error) {
        reply = CompletableFuture.failedFuture(error);
      }
      pending.add(reply);
      return reply;
    }

    private void ask(PositionalAction action, Consumer<Object> result) {
      request(action.id, action.method, action.arguments(), true, result);
    }

    private HoverRequest hover() {
      return new HoverRequest(ask(PositionalAction.HOVER.method, Map.of(), true), this::current);
    }

    void request(
        String actionId, String method, Map<String, Object> arguments, Consumer<Object> result) {
      request(actionId, method, arguments, false, result);
    }

    private void request(
        String actionId,
        String method,
        Map<String, Object> arguments,
        boolean positional,
        Consumer<Object> result) {
      if (!current()) return;
      var reply = ask(method, arguments, positional);
      reply.whenComplete((value, failure) ->
          SwingUtilities.invokeLater(() -> {
            pending.remove(reply);
            if (!current()) return;
            Runnable retry = () -> request(actionId, method, arguments, positional, result);
            if (failure != null) {
              if (automatic) return;
              reportRequestProblem(
                  actionId, "The engine couldn’t complete this request.", failure, retry);
              return;
            }
            try {
              result.accept(value);
            } catch (RuntimeException invalid) {
              if (!automatic && current())
                reportRequestProblem(
                    actionId, "Studio couldn’t read the engine’s reply.", invalid, retry);
            }
          }));
    }
  }

  private void reportRequestProblem(
      String actionId, String headline, Throwable failure, Runnable retry) {
    var title = Actions.get(actionId).name().replace("…", "");
    var said = NewerWorld.words(failure, headline, null);
    view.showProblem(
        new Problem(
            actionId,
            title,
            said.headline(),
            said.reason(),
            failure.toString(),
            said.again() ? retry : null));
  }

  void wordTyped(AeEditor editor) {
    var source = querySource();
    if (demo || source == null || source.editor() != editor || !source.canComplete()) return;
    if (editor.area().getSelectionStart() != editor.area().getSelectionEnd()) return;
    sourceChanged();
    completion = new Request(source, editor.area().getCaretPosition(), true);
    typingPause.restart();
  }

  private void completeAfterPause() {
    var request = completion;
    if (request != null && request.automatic) requestCompletions(request);
  }

  void dismissCompletion(AeEditor editor) {
    var request = completion;
    if (request == null || request.editor() != editor) return;
    typingPause.stop();
    request.cancel();
    completion = null;
  }

  void complete() {
    var source = querySource();
    if (source == null || !source.canComplete()) return;
    var request = begin();
    if (request == null) return;
    if (demo) {
      int caret = request.origin.caret();
      var reply = server.complete(request.editor().file(), request.text(), caret);
      if (request.current()) view.showCompletions(request.editor(), reply);
      return;
    }
    completion = request;
    requestCompletions(request);
  }

  private void requestCompletions(Request request) {
    request.request(
        "edit.complete",
        "textDocument/completion",
        Map.of(),
        true,
        reply -> {
          var result = CompletionResponse.decode(reply);
          if (!request.automatic || !result.items().isEmpty())
            view.showCompletions(request.editor(), result);
        });
  }

  /// Pointer documentation has its own lifetime so incidental mouse movement does not replace a
  /// command the builder is waiting for.
  @Nullable HoverRequest pointerHover(AeEditor editor, int offset) {
    var source = querySource();
    if (source == null || source.editor() != editor || menu != null) return null;
    if (pointer != null) pointer.cancel();
    pointer = new Request(source, offset);
    return pointer.hover();
  }

  void hover(@Nullable Menu clicked) {
    var request = use(clicked);
    if (request == null) return;
    if (clicked == null) request.editor().showDocumentation(request.origin.caret(), request::hover);
    else request.editor().showDocumentation(clicked.documentation, clicked.point);
  }

  void navigate(PositionalAction action, @Nullable Menu clicked) {
    var request = use(clicked);
    if (request == null) return;
    if (clicked != null) {
      choose(action, request, clicked.locations.getOrDefault(action, List.of()));
    } else {
      request.ask(action, reply -> choose(action, request, LanguageLocation.read(root, reply)));
    }
  }

  private void choose(PositionalAction action, Request request, List<LanguageLocation> locations) {
    if (locations.isEmpty()) {
      view.status(
          action == PositionalAction.REFERENCES
              ? "No references found here."
              : "No definition found here.");
      return;
    }
    var chosen =
        action == PositionalAction.DEFINITION && locations.size() == 1
            ? locations.getFirst()
            : view.chooseLocation(action.title(), locations);
    // A modal picker can dispatch input and connection events while it is open.
    if (chosen == null || !request.current()) return;
    view.open(new Jump(chosen, request, () -> unavailable(action, request, chosen)));
  }

  private void unavailable(PositionalAction action, Request request, LanguageLocation location) {
    // A file operation can refuse a jump without changing the source that requested it.
    var source = view.source();
    if (source == null || !request.at(source)) return;
    // A language jump advances navigation itself. A retry can only start at that new revision.
    Runnable retry =
        () -> {
          var current = querySource();
          if (current != null && source.navigation() == current.navigation() && request.at(current))
            navigate(action, null);
        };
    view.showProblem(
        new Problem(
            action.id,
            action.title(),
            location.label() + " is no longer available.",
            null,
            null,
            retry));
  }

  @Nullable Menu menu(AeEditor editor, int offset, Point point) {
    var source = querySource();
    if (source == null || source.editor() != editor) return null;
    sourceChanged();
    menu = new Menu(new Request(source, offset), new Point(point));
    return menu;
  }

  final class Menu {
    private final Request request;
    private final Point point;
    private final Map<PositionalAction, String> blocked = new EnumMap<>(PositionalAction.class);
    private final Map<PositionalAction, List<LanguageLocation>> locations =
        new EnumMap<>(PositionalAction.class);
    private @Nullable Object documentation;

    private Menu(Request request, Point point) {
      this.request = request;
      this.point = point;
    }

    @Nullable String unavailableReason(PositionalAction action) {
      return request.current()
          ? blocked.get(action)
          : "The editor has changed. Open the menu again.";
    }

    void probe(PositionalAction action, JMenuItem item) {
      setBlocked(action, item, "Checking this location…");
      var reply = request.ask(action.method, action.arguments(), true);
      reply.whenComplete((value, failure) ->
          SwingUtilities.invokeLater(() -> {
            if (menu != this || !request.pending.remove(reply)) return;
            String reason;
            if (!request.current()) reason = "The editor has changed. Open the menu again.";
            else if (failure != null)
              reason = "The engine couldn’t check this location. Reopen the menu to retry.";
            else reason = remember(action, value) ? null : "There is no result at this location.";
            setBlocked(action, item, reason);
          }));
    }

    private boolean remember(PositionalAction action, Object reply) {
      if (action == PositionalAction.HOVER) {
        if (!AeEditor.hasDocumentation(reply)) return false;
        documentation = reply;
      } else {
        var destinations = LanguageLocation.read(root, reply);
        if (destinations.isEmpty()) return false;
        locations.put(action, destinations);
      }
      return true;
    }

    private void setBlocked(PositionalAction action, JMenuItem item, @Nullable String reason) {
      if (reason == null) blocked.remove(action);
      else blocked.put(action, reason);
      item.setEnabled(reason == null);
      item.setToolTipText(reason);
      item.getAccessibleContext()
          .setAccessibleDescription(reason == null ? Actions.get(action.id).keyText() : reason);
    }

    void dismiss() {
      if (menu != this) return;
      request.cancelPending();
      // Swing hides the popup before dispatching the clicked item in the same event.
      SwingUtilities.invokeLater(this::cancel);
    }

    void cancel() {
      if (menu != this) return;
      request.cancel();
      menu = null;
    }
  }
}
