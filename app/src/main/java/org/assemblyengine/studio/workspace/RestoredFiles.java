package org.assemblyengine.studio.workspace;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.assemblyengine.studio.checkpoint.CheckpointStore.AppliedRestore;
import org.assemblyengine.studio.documents.ReviewDraft;

/// A restored file has two versions to consider. The approved source determines the editor's saved
/// baseline. An independent read of the site can reveal another writer's later change. Only open
/// files need their text, so large binary stores never pass through the editor.
record RestoredFiles(Map<Path, Source> written, Set<Path> deleted) {
  @FunctionalInterface
  interface Source {
    String text() throws IOException;
  }

  RestoredFiles {
    written = Map.copyOf(written);
    deleted = Set.copyOf(deleted);
  }

  static RestoredFiles from(AppliedRestore restore) {
    var written = new HashMap<Path, Source>();
    for (var path : restore.plan().written())
      written.put(Path.of(path), () -> restore.source().text(path));
    var deleted = restore.plan().deleted().stream().map(Path::of).collect(Collectors.toSet());
    return new RestoredFiles(written, deleted);
  }

  static RestoredFiles from(ReviewDraft draft) {
    var written = new HashMap<Path, Source>();
    draft.written().forEach((file, text) -> written.put(file, () -> text));
    return new RestoredFiles(written, Set.copyOf(draft.deleted()));
  }

  boolean changed() {
    return !written.isEmpty() || !deleted.isEmpty();
  }
}
