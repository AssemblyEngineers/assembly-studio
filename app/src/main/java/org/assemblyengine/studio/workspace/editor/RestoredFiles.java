package org.assemblyengine.studio.workspace.editor;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.assemblyengine.studio.checkpoint.CheckpointStore.AppliedRestore;
import org.assemblyengine.studio.documents.ReviewDraft;

/// A restored file has two versions to consider. The approved source determines the editor's saved
/// baseline. An independent read of the site can reveal another writer's later change. Only open
/// files need their text, so large binary stores never pass through the editor.
public record RestoredFiles(
    Map<Path, Source> written, Set<Path> deleted, List<Path> changedFolders) {
  /// Reads a restored file's approved text when an open tab needs it.
  @FunctionalInterface
  public interface Source {
    String text() throws IOException;
  }

  public RestoredFiles {
    written = Map.copyOf(written);
    deleted = Set.copyOf(deleted);
    changedFolders = List.copyOf(changedFolders);
  }

  public RestoredFiles(Map<Path, Source> written, Set<Path> deleted) {
    this(written, deleted, List.of());
  }

  public static RestoredFiles from(AppliedRestore restore) {
    var written = new HashMap<Path, Source>();
    for (var path : restore.plan().written())
      written.put(Path.of(path), () -> restore.source().text(path));
    var deleted = restore.plan().deleted().stream().map(Path::of).collect(Collectors.toSet());
    var folders =
        Stream.concat(
                restore.plan().createFolders().stream(), restore.plan().removeFolders().stream())
            .map(Path::of);
    return new RestoredFiles(written, deleted, folders.toList());
  }

  static RestoredFiles from(ReviewDraft draft) {
    var written = new HashMap<Path, Source>();
    draft.written().forEach((file, text) -> written.put(file, () -> text));
    return new RestoredFiles(written, Set.copyOf(draft.deleted()));
  }

  List<Path> diskWrites() {
    return Stream.<Collection<Path>>of(written.keySet(), deleted, changedFolders)
        .flatMap(Collection::stream)
        .toList();
  }
}
