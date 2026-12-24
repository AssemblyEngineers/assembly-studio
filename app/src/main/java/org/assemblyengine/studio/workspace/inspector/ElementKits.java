package org.assemblyengine.studio.workspace.inspector;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.contracts.LibraryStore;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.ServeChannel;
import org.assemblyengine.studio.serve.WorkspaceClient;
import org.assemblyengine.studio.serve.WorkspaceEdit;

/// Which kit files elements use: the ones their settings name, written or taken by default, as the
/// engine's member reply reports them.
///
/// What an element names is kept until its design file, the lock or the connection changes, so
/// painting a kit asks the engine nothing. The event thread calls it, and only once the engine has
/// answered for the text now open.
public final class ElementKits {
  private record Id(String path, int line, int character, String name, String kind) {}

  private record Source(long connection, Object text, Object lock) {}

  private record Named(Source source, Set<String> values) {}

  private final LanguageServer lsp;
  private final Path root;
  private final WorkspaceClient engine;
  private final Map<Id, Named> named = new HashMap<>();

  /// @param root the site's folder
  public ElementKits(LanguageServer lsp, Path root) {
    this.lsp = lsp;
    this.root = root;
    engine = new WorkspaceClient(ServeChannel.inBackground(lsp));
  }

  /// The real paths of the kits each of `elements` uses, in their order. It fails when the engine
  /// gives no answer for any one of them, since a partial answer would count too few.
  public CompletableFuture<List<Set<Path>>> of(List<LanguageServer.Element> elements) {
    long connection = lsp.connectionGeneration();
    var lock = stamp(Path.of("ae.lock"));
    var libraries = LibraryStore.folders(root);
    var found = new ArrayList<Set<Path>>(elements.size());
    CompletableFuture<Void> chain = CompletableFuture.completedFuture(null);
    // One request at a time, so a large site leaves the connection's places to other callers.
    for (var element : elements)
      chain =
          chain.thenComposeAsync(
              done ->
                  values(element, connection, lock)
                      .thenAccept(values -> found.add(files(element, values, libraries))),
              SwingUtilities::invokeLater);
    return chain.thenApply(done -> List.copyOf(found));
  }

  private CompletableFuture<Set<String>> values(
      LanguageServer.Element element, long connection, Object lock) {
    var id =
        new Id(
            element.path(),
            element.first(),
            element.firstCharacter(),
            element.name(),
            element.kind());
    var source = new Source(connection, text(element), lock);
    var known = named.get(id);
    if (known != null && known.source().equals(source))
      return CompletableFuture.completedFuture(known.values());
    var start = new WorkspaceEdit.Position(element.first(), element.firstCharacter());
    return engine
        .members(element.path(), start)
        .thenApplyAsync(
            reply -> {
              var values = kitValues(reply);
              // Text typed while the reply was on its way may not be what it answered for.
              if (source.text().equals(text(element))) named.put(id, new Named(source, values));
              return values;
            },
            SwingUtilities::invokeLater);
  }

  /// What the element's file holds now: the text the engine was last sent, or the file's stamp.
  private Object text(LanguageServer.Element element) {
    var file = Path.of(element.path());
    return lsp.buffer(file).<Object>map(sent -> sent).orElseGet(() -> stamp(file));
  }

  private Object stamp(Path file) {
    try {
      var facts = Files.readAttributes(root.resolve(file), BasicFileAttributes.class);
      return List.of(facts.lastModifiedTime(), facts.size());
    } catch (IOException absent) {
      return "absent";
    }
  }

  private static Set<String> kitValues(WorkspaceClient.Members reply) {
    var values = new LinkedHashSet<String>();
    for (var member : reply.members()) {
      var effective = reply.effective(member).orElse(null);
      if (member.type() == MemberType.DATA_FILE) addKit(values, effective);
      else if (effective instanceof MemberValue.RecordsValue records)
        // The contract gives a data file field of a record no default, so its rows say it all.
        for (var field : member.fields())
          if (field.type() == MemberType.DATA_FILE)
            for (var row : records.rows()) addKit(values, row.get(field.name()));
    }
    return Set.copyOf(values);
  }

  // The engine reads any `.aekit` as a kit, and refuses a kit setting any other file.
  private static void addKit(Set<String> values, MemberValue value) {
    if (value instanceof MemberValue.TextValue text && text.text().endsWith(".aekit"))
      values.add(text.text());
  }

  private Set<Path> files(
      LanguageServer.Element element, Set<String> values, Map<String, Path> libraries) {
    var reading = new DataValues(root, Path.of(element.path()), libraries);
    var files = new LinkedHashSet<Path>();
    for (var value : values) {
      var file = reading.resolve(value, true).file();
      if (file.isEmpty()) continue;
      try {
        files.add(root.resolve(file.get()).toRealPath());
      } catch (IOException gone) {
        // A file deleted since it was found is one no element can use.
      }
    }
    return files;
  }
}
