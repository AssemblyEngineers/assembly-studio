package org.assemblyengine.studio.workspace.extension;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.LanguageServer.Element;
import org.assemblyengine.studio.lsp.UnreadReply;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.serve.WorkspaceEdit.Position;
import org.assemblyengine.studio.workspace.editor.ElementRename;
import org.jspecify.annotations.Nullable;

/// Asks the engine who uses the selected element and which of those elements has a solve.
public final class SolveOwners {
  private SolveOwners() {}

  public static CompletableFuture<List<Element>> find(
      Path site, LanguageServer lsp, Element element, String snapshot) {
    var elements = lsp.elements();
    var path = Path.of(element.path());
    var file = site.resolve(path);
    var buffer = lsp.buffer(path);
    return CompletableFuture.supplyAsync(
            () -> {
              try {
                var text = buffer.isPresent() ? buffer.orElseThrow() : Files.readString(file);
                return ElementRename.declarationName(text, element).start();
              } catch (IOException noCurrentDeclaration) {
                return null;
              }
            })
        .thenCompose(position ->
            position == null
                ? CompletableFuture.completedFuture(List.of())
                : lsp.request(
                        "textDocument/references",
                        Map.of(
                            "textDocument",
                            Map.of("uri", file.toUri().toString()),
                            "position",
                            Map.of("line", position.line(), "character", position.character()),
                            "context",
                            Map.of("includeDeclaration", false)))
                    .thenCompose(
                        UnreadReply.reading(
                            "textDocument/references",
                            references ->
                                solveMembers(site, lsp, elements, element, references, snapshot))));
  }

  private static CompletableFuture<List<Element>> solveMembers(
      Path site,
      LanguageServer lsp,
      List<Element> elements,
      Element selected,
      @Nullable Object references,
      String snapshot) {
    if (references == null) return CompletableFuture.completedFuture(List.of());
    var referring = new java.util.LinkedHashSet<Element>();
    for (Object item : Json.array(references)) {
      // A location without one of these members fails the whole reply.
      var location = Json.object(Objects.requireNonNull(item));
      var file = Path.of(URI.create((String) location.get("uri"))).normalize();
      var range = Json.object(Objects.requireNonNull(location.get("range")));
      var start = Json.object(Objects.requireNonNull(range.get("start")));
      long line = (Long) Objects.requireNonNull(start.get("line"));
      long column = (Long) Objects.requireNonNull(start.get("character"));
      for (var owner : elements) {
        if (!owner.equals(selected)
            && owner.containsPosition(line, column)
            && site.resolve(owner.path()).equals(file)) {
          referring.add(owner);
          break;
        }
      }
    }
    if (referring.isEmpty()) return CompletableFuture.completedFuture(List.of());
    var workspace = new WorkspaceClient(ServeChannel.over(lsp));
    var checks = new ArrayList<CompletableFuture<Element>>(referring.size());
    for (var owner : referring) {
      checks.add(
          workspace
              .members(owner.path(), new Position(owner.first(), owner.firstCharacter()), snapshot)
              .thenApply(reply -> reply.solved().isEmpty() ? null : owner));
    }
    return CompletableFuture.allOf(checks.toArray(CompletableFuture<?>[]::new))
        .thenApply(ignored ->
            checks.stream()
                .map(CompletableFuture::join)
                .filter(java.util.Objects::nonNull)
                .toList());
  }
}
