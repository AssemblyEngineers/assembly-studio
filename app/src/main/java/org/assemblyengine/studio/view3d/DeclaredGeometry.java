package org.assemblyengine.studio.view3d;

import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.UnreadReply;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.serve.WorkspaceEdit.Position;
import org.assemblyengine.studio.view3d.OutlineLayer.Declaration;
import org.assemblyengine.studio.view3d.OutlineLayer.Identity;
import org.jspecify.annotations.Nullable;

/// Reads declared members independently of design cells. One request at a time keeps the engine's
/// request queue available to the editor even in a large site.
final class DeclaredGeometry {
  /// Where the outlines read from the design go.
  interface Outlines {
    /// Takes the declared elements' outlines when they change.
    void use(List<Declaration> declarations);

    /// The engine checked the design and found no element.
    void noElements();
  }

  private record Reading(
      long connection,
      long revision,
      long source,
      @Nullable String snapshot,
      List<Path> files,
      long compile,
      Map<String, Integer> versions) {}

  private final LanguageServer lsp;
  private final WorkspaceClient members;
  private final Path root;
  private final Outlines target;
  private @Nullable Reading reading;
  private List<Declaration> outlines = List.of();
  private @Nullable Reading addressed;
  private Map<Identity, Integer> lines = Map.of();

  DeclaredGeometry(LanguageServer lsp, Path root, Outlines target) {
    this.lsp = lsp;
    this.members = new WorkspaceClient(ServeChannel.over(lsp));
    this.root = root;
    this.target = target;
  }

  void refresh(List<Path> files) {
    var state = lsp.state();
    if (state == LanguageServer.State.UNAVAILABLE) {
      reading = null;
      publish(null, List.of(), Map.of());
      return;
    }
    if (!settled()) return;
    var checked = lsp.completedDesignCheck();
    // A checked design with no element yet is the moment before a builder's first one, which the
    // view frames once it appears.
    if (checked.isPresent() && lsp.elements().isEmpty()) target.noElements();
    var next =
        new Reading(
            lsp.connectionGeneration(),
            lsp.elementsRevision(),
            lsp.designSourceRevision(),
            lsp.elementsSnapshot().orElse(null),
            List.copyOf(files),
            checked.map(LanguageServer.DesignCheck::compile).orElse(-1L),
            Map.copyOf(lsp.fileVersions()));
    if (next.equals(reading)) return;
    reading = next;
    if (next.snapshot() == null
        || checked.filter(check -> !check.bound()).isPresent()
        || !lsp.elementVersions().equals(lsp.fileVersions())) {
      keepNamed(next);
    } else {
      var paths = new HashSet<>(files);
      var bound = lsp.elements();
      var elements =
          bound.stream().filter(element -> paths.contains(Path.of(element.path()))).iterator();
      readMembers(next, elements, new ArrayList<>(), sourceLines(bound));
    }
  }

  private boolean settled() {
    var state = lsp.state();
    return !lsp.checkingDesign()
        && (state == LanguageServer.State.READY || state == LanguageServer.State.PAUSED);
  }

  private boolean current(Reading request) {
    return reading == request
        && request.connection() == lsp.connectionGeneration()
        && request.revision() == lsp.elementsRevision()
        && request.source() == lsp.designSourceRevision()
        && request.versions().equals(lsp.fileVersions());
  }

  /// A retained wire can remain visible while the builder edits its file. Navigation requires a
  /// unique source position confirmed for the current text and connection.
  Map<Identity, Integer> sourceLines() {
    var shown = addressed;
    if (shown == null || !current(shown) || !settled()) return Map.of();
    long compile = lsp.completedDesignCheck().map(LanguageServer.DesignCheck::compile).orElse(-1L);
    return compile == shown.compile() ? lines : Map.of();
  }

  private static Map<Identity, Integer> sourceLines(List<LanguageServer.Element> elements) {
    // The Inspector looks up the retained binding by name. A duplicate cannot identify its form.
    var names = new HashMap<String, Integer>();
    for (var element : elements) names.merge(element.name(), 1, Integer::sum);
    var positions = new HashMap<Identity, Integer>();
    for (var element : elements) {
      if (names.getOrDefault(element.name(), 0) == 1)
        positions.put(new Identity(Path.of(element.path()), element.name()), element.first());
    }
    return positions;
  }

  private void readMembers(
      Reading request,
      Iterator<LanguageServer.Element> pending,
      List<Declaration> found,
      Map<Identity, Integer> positions) {
    if (!current(request)) return;
    if (!pending.hasNext()) {
      publish(request, found, positions);
      return;
    }
    var element = pending.next();
    members
        .members(
            element.path(),
            new Position(element.first(), element.firstCharacter()),
            request.snapshot())
        .whenComplete((reply, failure) ->
            SwingUtilities.invokeLater(() -> {
              if (!current(request)) return;
              if (failure == null && reply.retained().snapshot().equals(request.snapshot())) {
                // Findings during lowering can leave a current binding. A failed binding
                // keeps an older one, even when the edit was on disk with no open version.
                if (reply.retained().stale() && request.compile() != reply.retained().compile()) {
                  keepNamed(request);
                  return;
                }
                if (reply.element().name().equals(element.name())
                    && reply.element().kind().equals(element.kind())
                    && reply.element().component().equals(element.component())) {
                  var outline = OutlineLayer.fromMembers(Path.of(element.path()), reply);
                  if (!outline.values().isEmpty()) found.add(outline);
                }
              }
              readMembers(request, pending, found, positions);
            }));
  }

  private void keepNamed(Reading request) {
    var files = new HashSet<>(request.files());
    var candidates = outlines.stream().filter(outline -> files.contains(outline.file())).toList();
    var pending = candidates.stream().map(Declaration::file).distinct().iterator();
    readSymbols(request, pending, candidates, new HashMap<>());
  }

  private void readSymbols(
      Reading request,
      Iterator<Path> pending,
      List<Declaration> candidates,
      Map<Path, Map<String, Integer>> declared) {
    if (!current(request)) return;
    if (!pending.hasNext()) {
      retainNamed(request, candidates, declared);
      return;
    }
    var file = pending.next();
    var uri = root.resolve(file).toUri();
    lsp.request(
            "textDocument/documentSymbol", Map.of("textDocument", Map.of("uri", uri.toString())))
        .thenApply(
            UnreadReply.reading("textDocument/documentSymbol", reply -> symbolLines(uri, reply)))
        .whenComplete((positions, failure) ->
            SwingUtilities.invokeLater(() -> {
              if (failure == null) declared.put(file, positions);
              readSymbols(request, pending, candidates, declared);
            }));
  }

  private void retainNamed(
      Reading request, List<Declaration> candidates, Map<Path, Map<String, Integer>> symbols) {
    var kept = new ArrayList<Declaration>();
    var positions = new HashMap<Identity, Integer>();
    for (var outline : candidates) {
      var declarations = symbols.get(outline.file());
      if (declarations == null) {
        // If the read failed, leave the wire in view until the engine can confirm its source.
        kept.add(outline);
      } else if (declarations.containsKey(outline.name())) {
        kept.add(outline);
        positions.put(outline.identity(), declarations.get(outline.name()));
      }
    }
    publish(request, kept, positions);
  }

  static Map<String, Integer> symbolLines(URI uri, Object reply) {
    var lines = new HashMap<String, Integer>();
    for (var row : Json.array(reply)) {
      var symbol = Json.object(Objects.requireNonNull(row));
      var location = Json.object(Objects.requireNonNull(symbol.get("location")));
      if (!(symbol.get("name") instanceof String name)
          || name.isBlank()
          || !(location.get("uri") instanceof String reported)
          || !Path.of(URI.create(reported)).equals(Path.of(uri)))
        throw new IllegalArgumentException("Invalid document symbol");
      var range = Json.object(Objects.requireNonNull(location.get("range")));
      var start = Json.object(Objects.requireNonNull(range.get("start")));
      if (!(start.get("line") instanceof Long line) || line < 0 || line >= Integer.MAX_VALUE)
        throw new IllegalArgumentException("Invalid document symbol line");
      lines.merge(name, line.intValue(), (first, second) -> -1);
    }
    return Map.copyOf(lines);
  }

  private void publish(
      @Nullable Reading request, List<Declaration> next, Map<Identity, Integer> positions) {
    addressed = request;
    var unique = new HashMap<Identity, Integer>();
    for (var declaration : next) {
      var identity = declaration.identity();
      int line = positions.getOrDefault(identity, -1);
      if (line >= 0) unique.put(identity, line);
    }
    lines = Map.copyOf(unique);
    if (outlines.equals(next)) return;
    outlines = List.copyOf(next);
    target.use(outlines);
  }

  void close() {
    reading = null;
    addressed = null;
    lines = Map.of();
    outlines = List.of();
  }
}
