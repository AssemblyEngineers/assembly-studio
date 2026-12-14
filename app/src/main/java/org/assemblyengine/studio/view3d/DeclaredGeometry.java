package org.assemblyengine.studio.view3d;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.serve.WorkspaceEdit.Position;

/// Reads declared members independently of design cells. One request at a time keeps the engine's
/// request queue available to the editor even in a large site.
final class DeclaredGeometry {
  private record Reading(
      long connection, long revision, String snapshot, List<Path> files, long compile) {}

  private final LanguageServer lsp;
  private final WorkspaceClient members;
  private final Path root;
  private final View3dPane pane;
  private Reading reading;
  private List<OutlineLayer.Declaration> outlines = List.of();

  DeclaredGeometry(LanguageServer lsp, Path root, View3dPane pane) {
    this.lsp = lsp;
    this.members = new WorkspaceClient(ServeChannel.over(lsp));
    this.root = root;
    this.pane = pane;
  }

  void refresh(List<Path> files) {
    var state = lsp.state();
    if (state == LanguageServer.State.UNAVAILABLE) {
      reading = null;
      publish(List.of());
      return;
    }
    if (lsp.checkingDesign()
        || (state != LanguageServer.State.READY && state != LanguageServer.State.PAUSED)) return;
    var checked = lsp.completedDesignCheck();
    // A checked design with no element yet is the moment before a builder's first one, which the
    // view frames once it appears.
    if (checked.isPresent() && lsp.elements().isEmpty()) pane.designHasNoElements();
    var next =
        new Reading(
            lsp.connectionGeneration(),
            lsp.designCheckRevision(),
            lsp.elementsSnapshot().orElse(null),
            files,
            checked.map(LanguageServer.DesignCheck::compile).orElse(-1L));
    if (next.equals(reading)) return;
    reading = next;
    if (next.snapshot() == null
        || checked.filter(check -> !check.bound()).isPresent()
        || !lsp.elementVersions().equals(lsp.fileVersions())) {
      keepNamed(next);
    } else {
      var paths = new HashSet<>(files);
      var elements =
          lsp.elements().stream()
              .filter(element -> paths.contains(Path.of(element.path())))
              .iterator();
      readMembers(next, elements, new ArrayList<>());
    }
  }

  private boolean current(Reading request) {
    return reading == request
        && request.connection() == lsp.connectionGeneration()
        && request.revision() == lsp.designCheckRevision();
  }

  private void readMembers(
      Reading request,
      Iterator<LanguageServer.Element> pending,
      List<OutlineLayer.Declaration> found) {
    if (!current(request)) return;
    if (!pending.hasNext()) {
      publish(List.copyOf(found));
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
                if (reply.element().name().equals(element.name())) {
                  var outline = OutlineLayer.fromMembers(Path.of(element.path()), reply);
                  if (!outline.values().isEmpty()) found.add(outline);
                }
              }
              readMembers(request, pending, found);
            }));
  }

  private void keepNamed(Reading request) {
    var files = new HashSet<>(request.files());
    var candidates = outlines.stream().filter(outline -> files.contains(outline.file())).toList();
    var pending = candidates.stream().map(OutlineLayer.Declaration::file).distinct().iterator();
    readSymbols(request, pending, candidates, new HashMap<>());
  }

  private void readSymbols(
      Reading request,
      Iterator<Path> pending,
      List<OutlineLayer.Declaration> candidates,
      Map<Path, Set<String>> declared) {
    if (!current(request)) return;
    if (!pending.hasNext()) {
      publish(
          candidates.stream()
              .filter(outline ->
                  !declared.containsKey(outline.file())
                      || declared.get(outline.file()).contains(outline.name()))
              .toList());
      return;
    }
    var file = pending.next();
    var uri = root.resolve(file).toUri();
    lsp.request(
            "textDocument/documentSymbol", Map.of("textDocument", Map.of("uri", uri.toString())))
        .thenApply(reply -> symbolNames(uri, reply))
        .whenComplete((names, failure) ->
            SwingUtilities.invokeLater(() -> {
              if (failure == null) declared.put(file, names);
              readSymbols(request, pending, candidates, declared);
            }));
  }

  private static Set<String> symbolNames(java.net.URI uri, Object reply) {
    var names = new HashSet<String>();
    for (var row : Json.array(reply)) {
      var symbol = Json.object(row);
      var location = Json.object(symbol.get("location"));
      if (!(symbol.get("name") instanceof String name)
          || name.isBlank()
          || !(location.get("uri") instanceof String reported)
          || !Path.of(java.net.URI.create(reported)).equals(Path.of(uri)))
        throw new IllegalArgumentException("Invalid document symbol");
      names.add(name);
    }
    return names;
  }

  private void publish(List<OutlineLayer.Declaration> next) {
    if (outlines.equals(next)) return;
    outlines = next;
    pane.useOutlines(next);
  }

  void close() {
    reading = null;
    outlines = List.of();
  }
}
